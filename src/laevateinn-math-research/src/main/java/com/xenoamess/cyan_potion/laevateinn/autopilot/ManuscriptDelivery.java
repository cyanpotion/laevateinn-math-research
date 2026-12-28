package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;

/** The coordinator may select one already returned manuscript. Reply text never names a file to read. */
final class ManuscriptDelivery {
    private static final String MARKER = "@manuscript/main.tex";

    private ManuscriptDelivery() {}

    static String instruction(int step) {
        String field = switch (step) {
            case 1 -> "写初稿时用 data.body，按 prior 编号引用，不附 # References。本机会追加书目。";
            case 3 -> "改稿时用 data.body，保留 # References。未改稿的同版复核直接在 JSON 中填写原正文。";
            case 5 -> "修稿时填 clear=false，用 data.replacement.title 和 data.replacement.body，保留 # References。无需修稿时 replacement 填 null。";
            case 6 -> "仅在 mode=\"revise\" 时用 data.body，保留 # References。初核和对照不提交正文。";
            default -> "";
        };
        if (field.isEmpty()) return "";
        return """

                本轮可在工作区编辑 manuscript/main.tex。用 read_file 核对已有草稿，缺稿时用 write_file 创建，修订可用 apply_patch。
                工作区可能留有尚未采用的草稿，请对照本轮正式稿核查。文件只写完整英文正文，题名仍填在原 JSON 的 title 栏。
                沿用本步的普通段落、# 至 ### 节标题和公式格式，不写 TeX 文档外壳、JSON 或代码围栏。
                文件中公式的反斜杠只写一次。其余 JSON 字段仍按本步要求填写和转义。
                %s
                选用已写好的新稿时，在上述正文栏精确填写字符串 "%s"。不要改写路径或把标记拼进正文。
                也可直接在原正文栏写全文。未填写标记时不采用工作区文件。
                """.formatted(field, MARKER);
    }

    // A restored but unselected draft must not replace inline text or turn a read-only check into an edit.
    static void resolve(int step, ObjectNode data, String body) throws IOException {
        var replacement = data.path("replacement");
        String direct = data.path("body").textValue();
        String nested = replacement.path("body").textValue();
        if (!reference(direct) && !reference(nested)) return;

        ObjectNode target = switch (step) {
            case 1, 3 -> data;
            case 5 -> replacement instanceof ObjectNode edit && data.path("clear").isBoolean()
                    && !data.path("clear").booleanValue() ? edit : null;
            case 6 -> "revise".equals(data.path("mode").textValue()) ? data : null;
            default -> null;
        };
        if (target == null || !MARKER.equals(target.path("body").textValue())
                || data.has("body") && replacement.has("body")) {
            throw new IOException("请仅在本轮允许的正文栏使用完整的工作区正文标记。");
        }
        if (body == null || body.isBlank() || reference(body)) {
            throw new IOException("本轮未取得可用的工作区新稿，请核对正文或直接填写全文。");
        }
        // File text arrives after StageReply.parse. Check it as decoded JSON text without rewriting formulas.
        StageReply.checkedText(body);
        target.put("body", body);
    }

    private static boolean reference(String text) {
        return text != null && (text.stripLeading().startsWith("@") || text.contains(MARKER));
    }
}
