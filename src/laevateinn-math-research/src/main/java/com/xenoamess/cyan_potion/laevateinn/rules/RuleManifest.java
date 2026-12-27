package com.xenoamess.cyan_potion.laevateinn.rules;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Resolves one requested entry. Never substitutes defaults for a malformed manifest. */
record RuleManifest(List<String> files, String coordinator, String independent) {
    static final String PROMPT = "REFERENCE_AUDIT_PROMPT.md";
    private static final String EDIT_SECTION = "自动修订并复核至通过";
    private static final String READ_ONLY_SECTION = "仅核验";
    private static final String CHECKLIST = "docs/paper_lessons_learned/paper_checklist.md";
    private static final String ITERATION = "ITERATION_PROTOCOL.md";
    private static final String LITERATURE = "LITERATURE_MONITORING.md";
    private static final String STORAGE = "Research_Storage.md";
    private static final String POLICY = "RESEARCH_REVIEW_V2.json";
    private static final String RUBRIC = "REVIEW_RUBRIC.md";
    private static final String AUDIT = "REFERENCE_AUDIT.md";
    private static final String TEMPLATE = "REFERENCE_AUDIT_TEMPLATE.md";
    private static final String POOL = "JOURNAL_POOL.md";
    private static final String SELECTION = "TOPIC_SELECTION.md";
    private static final String LEAN = "PALOMAR_RELEASE_GUIDE.md";
    private static final Map<String, List<String>> LEGACY = Map.ofEntries(
            Map.entry("0", List.of("TOPIC_REVIEW.md", SELECTION, "Research_Scouting_Index.md", POOL,
                    "papers/INDEX.md", "analysis/review_topics.py")),
            Map.entry("1", List.of(ITERATION, LITERATURE, AUDIT, CHECKLIST, STORAGE)),
            Map.entry("2", List.of(SELECTION, POOL)),
            Map.entry("3", List.of(ITERATION, RUBRIC, POLICY, CHECKLIST)),
            Map.entry("4", List.of(ITERATION, LEAN, STORAGE)),
            Map.entry("5", List.of(RUBRIC, POLICY, ITERATION, "analysis/render_review_zh.py")),
            Map.entry("6", List.of(PROMPT, AUDIT, TEMPLATE)),
            Map.entry("7", List.of("docs/paper_lessons_learned/README.md", CHECKLIST)),
            Map.entry("reproduction", List.of(STORAGE, ITERATION, LEAN, AUDIT, CHECKLIST)),
            Map.entry("publication_watch", List.of(LITERATURE, AUDIT, ITERATION)),
            Map.entry("journal_delivery", List.of(SELECTION, POOL, CHECKLIST, AUDIT, STORAGE)),
            Map.entry("zenodo_preprint", List.of("ZENODO_RELEASE_GUIDE.md", AUDIT)));
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    static RuleManifest legacy(String task) throws IOException {
        require(LEGACY.containsKey(task), "私人规范未指定该任务");
        var files = new ArrayList<>(List.of("AGENTS.md", "README.md", "MEMORY.md"));
        for (String file : LEGACY.get(task)) {
            files.add(file.contains("/") ? file : "docs/research/" + file);
        }
        return new RuleManifest(files, EDIT_SECTION, READ_ONLY_SECTION);
    }

    static RuleManifest parse(String content, String task, boolean bundled) throws IOException {
        JsonNode manifest = parseObject(content, "rules.json");
        require(manifest.path("format").isInt() && manifest.path("format").intValue() == 1,
                "rules.json 版本不兼容");
        require(!bundled || "math_research_public".equals(manifest.path("name").textValue()), "未识别公共规范包");
        Set<String> supported = Set.of("format", "name", "languages", "common", "steps", "optional", "sections");
        require(manifest.properties().stream().allMatch(entry -> supported.contains(entry.getKey())),
                "rules.json 含有未支持的字段");
        var files = new ArrayList<String>();
        append(files, manifest.path("common"), "common");
        String group = task.matches("[0-7]") ? "steps" : "optional";
        JsonNode specific = manifest.path(group).path(task);
        require(!specific.isEmpty(), "rules.json 缺少任务 " + task);
        append(files, specific, task);
        if (!"6".equals(task)) {
            return new RuleManifest(files, "", "");
        }
        for (String required : List.of(PROMPT, AUDIT, TEMPLATE)) {
            require(files.stream().filter(file -> file.equals(required) || file.endsWith("/" + required)).count() == 1,
                    "rules.json 第 6 步缺少或重复 " + required);
        }
        JsonNode sections = manifest.path("sections").path("6");
        String coordinator = sections.path("use").textValue();
        String independent = sections.path("independent").textValue();
        require(coordinator != null && !coordinator.isBlank() && independent != null && !independent.isBlank()
                && !coordinator.equals(independent), "rules.json 第 6 步必须指定两个不同章节");
        require(!READ_ONLY_SECTION.equals(coordinator.strip()) && !EDIT_SECTION.equals(independent.strip()),
                "rules.json 第 6 步修订与只读章节的角色不符");
        return new RuleManifest(files, coordinator, independent);
    }

    private static void append(List<String> files, JsonNode entries, String label) throws IOException {
        require(entries.isArray(), "rules.json 缺少有效清单 " + label);
        for (JsonNode entry : entries) {
            require(entry.isTextual() && !entry.textValue().isBlank(), "rules.json 文件路径无效");
            files.add(entry.textValue());
        }
    }

    private static JsonNode parseObject(String content, String file) throws IOException {
        JsonNode value;
        try {
            value = JSON.readTree(content);
        } catch (IOException invalid) {
            // Parser diagnostics can include verbatim private input.
            throw new IOException(file + " JSON 格式错误");
        }
        require(value.isObject(), file + " 必须为 JSON 对象");
        return value;
    }

    static void validatePolicy(String content, String file) throws IOException {
        JsonNode policy = parseObject(content, file);
        require(policy.path("schema_version").isInt() && policy.path("schema_version").intValue() == 2
                && policy.path("rubric_version").isTextual() && !policy.path("rubric_version").textValue().isBlank(),
                file + " 量表版本无效");
        Set<String> keys = new HashSet<>();
        Set<String> foundation = new HashSet<>();
        for (String group : List.of("foundation", "composite")) {
            JsonNode dimensions = policy.path(group);
            require(dimensions.isArray() && !dimensions.isEmpty(), file + " 缺少 " + group);
            for (JsonNode item : dimensions) {
                for (String field : List.of("key", "label_zh", "description_zh")) {
                    require(item.path(field).isTextual() && !item.path(field).textValue().isBlank(),
                            file + " 维度字段无效 " + field);
                }
                String key = item.get("key").textValue();
                require(keys.add(key), file + " 量表维度重复");
                if ("foundation".equals(group)) {
                    foundation.add(key);
                    continue;
                }
                require(!item.has("score_source") || "verified_contribution".equals(item.path("score_source").textValue()),
                        file + " 未知的评分来源");
                JsonNode weights = item.path("weights");
                require(weights.isObject(), file + " 缺少权重");
                BigDecimal sum = BigDecimal.ZERO;
                for (var entry : weights.properties()) {
                    JsonNode value = entry.getValue();
                    require(foundation.contains(entry.getKey()) && value.isNumber(), file + " 权重或维度无效");
                    BigDecimal weight = value.decimalValue();
                    // Reject sparse exponents before add() expands them. Valid positive weights
                    // must supply the intervening digits somewhere in the policy to reach 100.
                    require(weight.signum() > 0 && weight.compareTo(BigDecimal.valueOf(100)) <= 0
                            && weight.scale() <= content.length(),
                            file + " 权重或维度无效");
                    sum = sum.add(weight);
                }
                require(sum.compareTo(BigDecimal.valueOf(100)) == 0, file + " 权重之和必须为 100");
            }
        }
    }

    static void require(boolean condition, String message) throws IOException {
        if (!condition) {
            throw new IOException(message);
        }
    }
}
