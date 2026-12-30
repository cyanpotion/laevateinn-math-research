package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;

import java.io.IOException;
import java.util.OptionalInt;

/** Anonymous writing advice. A locally compiled page count is not a publisher's acceptance decision. */
final class PublicationFit {
    private PublicationFit() {}

    static String target(Stage.Context context) {
        try {
            var choice = JournalStage.firstChoice(context);
            OutboundMaterial.check(choice.journal(), true);
            OutboundMaterial.check(choice.route(), true);
            return "本篇首投写作目标（仅供核对，非投稿授权）" + JsonNodeFactory.instance.objectNode()
                    .put("期刊", choice.journal()).put("栏目或路线", choice.route());
        } catch (IOException unavailable) {
            // A missing, withdrawn or unverifiable selection must not block an otherwise valid review.
            return "";
        }
    }

    static String layout(int edition, OptionalInt pages) {
        return pages.isPresent() ? "第 " + edition + " 版本机编译的 PDF 共 " + pages.getAsInt()
                + " 页。刊方模板、参考文献计页方式和最终排版可能不同。" : "";
    }

    static String layout(Stage.Context context) {
        try {
            return layout(context.edition(), context.notebook().verifiedPageCount(context.id(), context.edition()));
        } catch (IOException unavailable) {
            // Optional advice cannot certify an unreadable build. Required checks still use the original verifier.
            return "";
        }
    }

    static String context(Stage.Context context) {
        String target = target(context);
        String layout = layout(context);
        return target.isEmpty() ? layout : layout.isEmpty() ? target : target + "\n" + layout;
    }
}
