package com.xenoamess.cyan_potion.laevateinn.zenodo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoApi.JSON;

/** Public fields are deliberately selected here. No serialization of the local identity or review. */
final class DepositMetadata {
    private DepositMetadata() {
    }

    // Pasted names may contain non-breaking spaces. Preserve spacing within a field.
    static String strip(String text) {
        int start = 0, end = text.length();
        while (start < end && space(text.charAt(start))) start++;
        while (end > start && space(text.charAt(end - 1))) end--;
        return text.substring(start, end);
    }

    private static boolean space(int c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    static String required(String text) {
        if (text == null || text.length() > 32_768 || text.chars().allMatch(DepositMetadata::space)) {
            throw new IllegalArgumentException("请检查必填字段和文本长度。");
        }
        return strip(text);
    }

    static String orcid(String input) {
        String value = input == null ? "" : strip(input);
        if (value.isEmpty()) return "";
        String id = value.replaceFirst("(?i)^https://orcid\\.org/", "");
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
        check(remote, expected, false);
    }

    static void checkPublic(JsonNode remote, ObjectNode expected) throws IOException {
        check(remote, expected, true);
    }

    private static void check(JsonNode remote, ObjectNode expected, boolean published) throws IOException {
        checkField(expected.path("title").equals(remote.path("title")), "英文题名");
        checkField(expected.path("publication_date").equals(remote.path("publication_date")), "发布日期");
        checkField(expected.path("access_right").equals(remote.path("access_right")), "公开范围");
        var authors = expected.path("creators");
        var creators = remote.path("creators");
        checkField(authors.equals(creators) || published && structuredAuthors(creators, authors),
                "作者顺序、署名、单位或 ORCID");
        JsonNode license = remote.path("license");
        JsonNode notes = remote.path("notes");
        checkField(preprint(remote), "稿件类型");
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

    // Do not splice two incomplete representations together or disregard a conflicting one.
    private static boolean preprint(JsonNode metadata) {
        boolean flat = metadata.has("upload_type") || metadata.has("publication_type");
        if (flat && (!"publication".equals(metadata.path("upload_type").textValue())
                || !"preprint".equals(metadata.path("publication_type").textValue()))) return false;
        if (!metadata.has("resource_type")) return flat;
        var resource = metadata.path("resource_type");
        boolean pair = resource.has("type") || resource.has("subtype");
        if (pair && (!"publication".equals(resource.path("type").textValue())
                || !"preprint".equals(resource.path("subtype").textValue()))) return false;
        return resource.has("id") ? "publication-preprint".equals(resource.path("id").textValue()) : pair;
    }

    // Only anonymous readback may use the expanded personal-author shape. An upload
    // still requires the exact approved draft, without extra roles or identifiers.
    private static boolean structuredAuthors(JsonNode actual, JsonNode expected) {
        if (!actual.isArray() || actual.size() != expected.size()) return false;
        for (int i = 0; i < expected.size(); i++) {
            JsonNode row = actual.get(i);
            JsonNode approved = expected.get(i);
            JsonNode person = row.path("person_or_org");
            if (!only(row, "person_or_org", "affiliations")
                    || !only(person, "type", "name", "family_name", "given_name", "identifiers")
                    || !"personal".equals(person.path("type").textValue())) return false;
            String name = approved.path("name").textValue();
            if (!name.equals(person.path("name").textValue())) return false;
            if (person.has("family_name") || person.has("given_name")) {
                int split = name.indexOf(',');
                if (!strip(name.substring(0, split)).equals(person.path("family_name").textValue())
                        || !strip(name.substring(split + 1)).equals(person.path("given_name").textValue())) return false;
            }
            if (approved.has("affiliation")) {
                var affiliations = row.path("affiliations");
                if (!affiliations.isArray() || affiliations.size() != 1 || !only(affiliations.get(0), "name")
                        || !approved.get("affiliation").equals(affiliations.at("/0/name"))) return false;
            } else if (!emptyList(row, "affiliations")) return false;
            if (approved.has("orcid")) {
                var ids = person.path("identifiers");
                if (!ids.isArray() || ids.size() != 1 || !only(ids.get(0), "scheme", "identifier")
                        || !"orcid".equals(ids.at("/0/scheme").textValue())
                        || !approved.get("orcid").equals(ids.at("/0/identifier"))) return false;
            } else if (!emptyList(person, "identifiers")) return false;
        }
        return true;
    }

    private static boolean only(JsonNode object, String... fields) {
        var allowed = Set.of(fields);
        return object.isObject() && object.properties().stream().allMatch(entry -> allowed.contains(entry.getKey()));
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
