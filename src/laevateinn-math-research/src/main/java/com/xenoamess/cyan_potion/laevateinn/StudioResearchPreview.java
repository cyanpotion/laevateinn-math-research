package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;

import java.io.IOException;
import java.util.function.Consumer;

/** The same local disclosure rules apply to public coordinator events from either provider. */
final class StudioResearchPreview {
    private StudioResearchPreview() { }

    static void show(Consumer<String> display, String action, String detail) {
        if (ResponsesClient.structuredProgress(detail)) {
            display.accept(action + " · 已隐藏稿件或结构化数据。");
            return;
        }
        try {
            OutboundMaterial.check(detail, true);
            display.accept(action + " · " + detail);
        } catch (IOException privateMaterial) {
            // A public notification may still quote signed manuscript metadata.
            display.accept(action + " · 已隐藏可能含有私人信息的内容。");
        }
    }
}
