package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.formalization.DeclarationNames;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Stateless reply checks. ProofStage owns manuscript matching, batch state and proof checking. */
final class ProofSubmission {
    private static final String SHAPE = "data 须为对象，包含 claims 数组。整份证明另填 declarations 数组，"
            + "分批证明另填 proofBatch 对象并将 claims 置为 []。二者不可同时提交，不要添加其他字段。";
    private static final String SOURCE = "源码模式下 data 仅含 claims 数组或固定标记 @lean/claims.json。"
            + "两份 Lean 文件写入本轮工作区，不要在 data 中提交其他路径、declarations 或 proofBatch。";
    private static final Pattern FIELD = Pattern.compile("[｜\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");

    static final String PREMISE_LIST = "的 premises 用「；」分隔后有空项或重复项。请删去多余的分号或重复的前提，无前提写「无」。";

    private ProofSubmission() {}

    // Only expand an explicit reference to the immutable copy collected with this answer.
    // A correction can supply an inline array, never read another file.
    static void validateDelivery(ObjectNode data, ProofSources sources) throws IOException {
        if (sources == null || !"@lean/claims.json".equals(data.path("claims").textValue())) {
            validate(data, sources != null);
            return;
        }
        try {
            if (sources.claims().isBlank()) throw new IOException("本轮没有可用的结论清单文件。");
            data.set("claims", StageReply.checkedDocument(sources.claims()));
            validate(data, true);
        } catch (IOException invalid) {
            throw new IOException("lean/claims.json 交付有误。" + invalid.getMessage()
                    + "本次修正可直接提交完整数组。若需编辑文件，报 INCOMPLETE，列出要修正的位置供下轮续写。");
        }
    }

    static void validate(JsonNode data, boolean sourceFiles) throws IOException {
        if (data == null || !data.isObject() || !data.path("claims").isArray())
            throw new IOException(sourceFiles ? SOURCE : SHAPE);
        JsonNode claims = data.get("claims");
        if (sourceFiles && data.size() != 1) throw new IOException(SOURCE);
        // The pilot only validates complete deliveries here. Progress reports retain their workspace files.
        if (sourceFiles && claims.isEmpty())
            throw new IOException("源码模式下 COMPLETE 须提供全文非空 claims，与两份文件的声明逐项对应。"
                    + "若尚有缺口，请改报 INCOMPLETE 并注明续写位置。");
        if (data.has("proofBatch")) {
            if (data.size() != 2 || !claims.isEmpty()) throw new IOException(SHAPE);
            batch(data.get("proofBatch"));
            return;
        }
        JsonNode declarations = data.get("declarations");
        if (data.size() != (declarations == null ? 1 : 2) || declarations != null && !declarations.isArray())
            throw new IOException(SHAPE);

        // A recheck can submit just line, statement and a possibly unknown target.
        Set<String> targets = new HashSet<>();
        int index = 0;
        for (var claim : claims) {
            claim(claim, ++index, sourceFiles || declarations != null, targets);
        }
        if (declarations == null) return;
        if (declarations.size() != claims.size())
            throw new IOException("data.declarations 须与 claims 数量相同，每个 target 对应一项。"
                    + "若无法写全，保留完整 claims，省略 declarations，标 INCOMPLETE 并在 gaps 说明缺口。");
        index = 0;
        for (var item : declarations) {
            String at = "data.declarations 第 " + ++index + " 项";
            if (!item.isObject() || item.size() != 3 || !item.path("target").isTextual()
                    || !item.has("statement") || !item.has("proof"))
                throw new IOException(at + "只填 target、statement 和 proof 三个字符串。");
            if (!targets.remove(item.get("target").textValue()))
                throw new IOException(at + "的 target 须与 claims 中尚未使用的声明名完全一致，不得重复。");
            declaration(item, at);
        }
    }

    private static void claim(JsonNode item, int index, boolean full, Set<String> targets) throws IOException {
        String at = "data.claims 第 " + index + " 项";
        boolean brief = !full && item.size() == 3;
        boolean detailed = item.size() == 5 && item.has("premises") && item.has("evidenceLine");
        if (!item.isObject() || !item.has("line") || !item.has("statement") || !item.has("target")
                || !brief && !detailed)
            throw new IOException(at + "只填 line、statement、target、premises、evidenceLine 五个字段。"
                    + (full ? "" : "核定后的复查可同时省略 premises 和 evidenceLine。"));
        if (!positive(item.get("line")))
            throw new IOException(at + "的 line 须为从 1 起的正文行号整数。题名不计，空行计数。");
        if (!singleLine(item.get("statement").textValue()))
            throw new IOException(at + "的 statement 须为非空单行原文字符串，不含控制符或「｜」。");
        String target = item.get("target").textValue();
        if (target == null || (target.isEmpty() ? full : !DeclarationNames.source(target)))
            throw new IOException(at + "的 target 须为普通英文 Lean 声明名字符串，可用点分段。"
                    + (full ? "" : "核定后的复查若未知名称可填空字符串。"));
        if (!target.isEmpty() && !targets.add(target))
            throw new IOException(at + "的 target 与前项重复。每个断言须有独立的声明名。");
        if (full) {
            try {
                ProofDraft.validateTargets(List.of(target));
            } catch (IOException invalid) {
                throw new IOException(at + "的 target 须避开 Lean 关键字、内核原语和公理名。请同步更新对应声明。");
            }
        }
        if (brief) return;
        String premises = item.get("premises").textValue();
        if (!singleLine(premises) || !premises.equals(premises.strip()))
            throw new IOException(at + "的 premises 须为非空单行字符串，不含首尾空白、控制符或「｜」。无前提写「无」。");
        if (ProofStageInventory.invalidPremises(premises)) throw new IOException(at + PREMISE_LIST);
        if (!positive(item.get("evidenceLine")))
            throw new IOException(at + "的 evidenceLine 须为从 1 起的整数，填写证明或构造在正文中的起始行号。");
    }

    private static void batch(JsonNode part) throws IOException {
        if (!part.isObject() || part.size() != 3 || !part.path("key").isTextual() || part.get("key").textValue().isBlank()
                || !positive(part.path("start")) || !part.path("items").isArray())
            throw new IOException("data.proofBatch 只填 key（清单码字符串）、start（从 1 起的整数）和 items（数组）。"
                    + "原样填写本轮清单码和起点。起点尚未推完时填空数组，标 INCOMPLETE，在 gaps 说明缺口。");
        int index = 0;
        for (var item : part.get("items")) {
            String at = "data.proofBatch.items 第 " + ++index + " 项";
            if (!item.isObject() || item.size() != 2 || !item.has("statement") || !item.has("proof"))
                throw new IOException(at + "只填 statement 和 proof 两个字符串。目标名由本机按顺序补入，不要填 target。");
            declaration(item, at);
        }
    }

    private static void declaration(JsonNode item, String at) throws IOException {
        if (!singleLine(item.path("statement").textValue()))
            throw new IOException(at + "的 statement 须为非空单行字符串，只写 Lean 参数和冒号后的命题。");
        if (!item.path("proof").isTextual() || item.get("proof").textValue().isBlank())
            throw new IOException(at + "的 proof 须为非空字符串，多行策略在同一字符串中用 \\n 分隔，不要填数组。");
    }

    private static boolean positive(JsonNode value) {
        return value.isInt() && value.intValue() >= 1;
    }

    private static boolean singleLine(String value) {
        return value != null && !value.isBlank() && !FIELD.matcher(value).find();
    }
}
